package com.lee.AllInOneStocks;

import org.junit.jupiter.api.Test;
import com.lee.AllInOneStocks.support.IsolatedApplicationTest;
import org.springframework.beans.factory.annotation.Autowired;
import javax.sql.DataSource;
import static org.assertj.core.api.Assertions.assertThat;

class AllInOneStocksApplicationTests extends IsolatedApplicationTest {
    @Autowired DataSource dataSource;

	@Test
	void contextLoads() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).startsWith("jdbc:h2:mem:");
        }
	}

}
