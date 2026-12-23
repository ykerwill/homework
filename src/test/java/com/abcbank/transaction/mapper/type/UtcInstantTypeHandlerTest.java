package com.abcbank.transaction.mapper.type;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDateTime;

import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UtcInstantTypeHandlerTest {

    @Test
    void mapsUtcMicrosecondsAndNullableColumns() throws Exception {
        UtcInstantTypeHandler handler = new UtcInstantTypeHandler();
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        Instant instant = Instant.parse("2026-01-01T02:03:04.123456Z");
        LocalDateTime column = LocalDateTime.parse("2026-01-01T02:03:04.123456");

        handler.setNonNullParameter(statement, 1, instant, JdbcType.TIMESTAMP);
        verify(statement).setObject(1, column);
        when(result.getObject("created_at", LocalDateTime.class)).thenReturn(column);
        when(result.getObject(1, LocalDateTime.class)).thenReturn(column);
        assertThat(handler.getNullableResult(result, "created_at")).isEqualTo(instant);
        assertThat(handler.getNullableResult(result, 1)).isEqualTo(instant);
        assertThat(handler.getNullableResult(result, "finished_at")).isNull();
    }
}
