package com.lee.AllInOneStocks.domain.holding.repository;

import com.lee.AllInOneStocks.domain.holding.Holding;
import com.lee.AllInOneStocks.domain.stock.Stock;
import com.lee.AllInOneStocks.domain.user.User;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
import java.util.List;
import org.springframework.data.jpa.repository.EntityGraph;

public interface HoldingRepository extends JpaRepository<Holding, Long> {
    Optional<Holding> findByUserAndStock(User user, Stock stock);

    @EntityGraph(attributePaths = "stock")
    List<Holding> findAllByUserId(Long userId);
}
