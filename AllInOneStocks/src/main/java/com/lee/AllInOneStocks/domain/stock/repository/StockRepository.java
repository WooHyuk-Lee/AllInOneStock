package com.lee.AllInOneStocks.domain.stock.repository;

import com.lee.AllInOneStocks.domain.stock.Stock;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface StockRepository extends JpaRepository<Stock, String> {
    List<Stock> findByNameContaining(String name);
}
