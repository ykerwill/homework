package com.abcbank.transaction;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import javax.sql.DataSource;

import com.abcbank.transaction.entity.AccountBalance;
import com.abcbank.transaction.entity.TransactionDetail;
import com.abcbank.transaction.mapper.AccountBalanceMapper;
import com.abcbank.transaction.mapper.TransactionDetailMapper;
import com.abcbank.transaction.mapper.type.UtcInstantTypeHandler;
import com.abcbank.transaction.util.DateTimeUtils;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.type.TypeAliasRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "spring.flyway.enabled=false")
class TransactionApplicationTest {

    @MockitoBean
    private DataSource dataSource;

    @Test
    void returnsServerTimeAtMicrosecondPrecision() {
        Instant before = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant now = DateTimeUtils.now();

        assertThat(now).isBetween(before, Instant.now());
        assertThat(now.getNano() % 1_000).isZero();
    }

    @Test
    void mapsTableNamesToEntities(@Autowired SqlSessionFactory factory) {
        TypeAliasRegistry aliases = factory.getConfiguration().getTypeAliasRegistry();
        assertThat(aliases.resolveAlias("account_balance")).isEqualTo(AccountBalance.class);
        assertThat(aliases.resolveAlias("transaction_detail")).isEqualTo(TransactionDetail.class);
    }

    @Test
    void loadsMapperXmlWithoutCachingBalanceReads(@Autowired SqlSessionFactory factory) {
        Configuration configuration = factory.getConfiguration();
        assertThat(configuration.hasMapper(AccountBalanceMapper.class)).isTrue();
        assertThat(configuration.hasMapper(TransactionDetailMapper.class)).isTrue();
        assertThat(configuration.hasStatement(AccountBalanceMapper.class.getName() + ".lockAccounts")).isTrue();
        assertThat(configuration.hasStatement(TransactionDetailMapper.class.getName() + ".insertDetail")).isTrue();
        assertThat(configuration.isMapUnderscoreToCamelCase()).isTrue();
        assertThat(configuration.isCacheEnabled()).isFalse();
        assertThat(configuration.getLocalCacheScope()).isEqualTo(LocalCacheScope.STATEMENT);
        assertThat(configuration.getTypeHandlerRegistry().getTypeHandler(Instant.class))
                .isInstanceOf(UtcInstantTypeHandler.class);
    }
}
