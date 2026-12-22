package com.lee.AllInOneStocks.controller;
import com.lee.AllInOneStocks.domain.order.*;
import com.lee.AllInOneStocks.domain.order.repository.OrderRepository;
import com.lee.AllInOneStocks.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.data.domain.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.math.BigInteger;
import java.time.LocalDateTime;

@RestController @RequestMapping("/api/orders") @RequiredArgsConstructor
@Transactional(readOnly=true)
public class OrderReadController {
 private final com.lee.AllInOneStocks.service.PortfolioService portfolios;
 @GetMapping("/recovery-scope") public java.util.Map<String,String> recoveryScope(Authentication auth) {
  return java.util.Map.of("scope", portfolios.legacyDemoScope(auth.getName())
      .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
 }
 private final OrderRepository orders;
 private final UserService users;
 public record Row(Long id,String stockCode,String stockName,OrderType type,Integer quantity,String price,
                   String totalAmount,LocalDateTime executedAt,OrderStatus status) {
  static Row from(Order o){return new Row(o.getId(),o.getStock().getCode(),o.getStock().getName(),o.getType(),
   o.getFilledQuantity(),o.getPrice()==null?null:o.getPrice().toString(),o.getPrice()==null || o.getFilledQuantity()==null?null:
   BigInteger.valueOf(o.getPrice()).multiply(BigInteger.valueOf(o.getFilledQuantity())).toString(),o.getCreatedAt(),o.getStatus());}
 }
 public record History(java.util.List<Row> content,int page,int totalPages,long totalElements) {}
 @GetMapping public History list(Authentication auth,@RequestParam(defaultValue="0") int page,
        @RequestParam(defaultValue="20") int size,@RequestParam(required=false) OrderType type){
  if(page<0 || page>100000 || size<1 || size>100)throw new IllegalArgumentException("Invalid pagination");
  Long uid=users.getUserIdByEmail(auth.getName());
  var result=orders.historyIds(uid,type,PageRequest.of(page,size));
  return new History(rows(uid,result.getContent()),page,result.getTotalPages(),result.getTotalElements());
 }

 private java.util.List<Row> rows(Long uid, java.util.List<Long> ids) {
  if (ids.isEmpty()) return java.util.List.of();
  return orders.historyRows(uid, ids).stream().map(Row::from).toList();
 }

 public record CursorHistory(java.util.List<Row> content, Long nextBeforeId) {}

 @GetMapping("/cursor")
 public CursorHistory cursor(Authentication auth, @RequestParam(required=false) Long beforeId,
        @RequestParam(defaultValue="20") int size, @RequestParam(required=false) OrderType type) {
  if (size < 1 || size > 100 || (beforeId != null && beforeId < 1))
   throw new IllegalArgumentException("Invalid cursor");
  Long uid = users.getUserIdByEmail(auth.getName());
  var ids = orders.cursorIds(uid, type, beforeId, PageRequest.of(0, size + 1));
  if (ids.size() <= size) return new CursorHistory(rows(uid, ids), null);
  return new CursorHistory(rows(uid, ids.subList(0, size)), ids.get(size - 1));
 }
 @GetMapping("/{id}") public Row one(Authentication auth,@PathVariable Long id){
  return orders.findByIdAndUserId(id,users.getUserIdByEmail(auth.getName())).map(Row::from)
    .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
 }
 public record Lookup(String outcome,Row order) {}
 @GetMapping("/by-key") public Lookup lookup(Authentication auth,@RequestParam String key){
  if(!key.matches("[A-Za-z0-9_-]{1,64}"))throw new IllegalArgumentException("Invalid key");
  return orders.findByUserIdAndIdempotencyKey(users.getUserIdByEmail(auth.getName()),key)
    .map(o->new Lookup("CONFIRMED",Row.from(o))).orElse(new Lookup("NOT_FOUND_YET",null));
 }
}
