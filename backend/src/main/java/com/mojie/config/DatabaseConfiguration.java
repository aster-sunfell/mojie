package com.mojie.config;

import com.mojie.common.security.UserScope;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.*;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.datasource.AbstractDataSource;

@Configuration
public class DatabaseConfiguration {
  @Bean("maintenancePool")
  @ConfigurationProperties("spring.datasource.hikari")
  HikariDataSource maintenancePool(DataSourceProperties properties) {
    return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
  }

  @Bean("tenantPool")
  @ConfigurationProperties("spring.datasource.hikari")
  HikariDataSource tenantPool(DataSourceProperties properties) {
    var pool = properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    pool.setConnectionInitSql("SET ROLE mojie_tenant");
    return pool;
  }

  @Primary
  @Bean
  DataSource dataSource(
      @Qualifier("maintenancePool") DataSource admin, @Qualifier("tenantPool") DataSource tenants) {
    return new AbstractDataSource() {
      public Connection getConnection() throws SQLException {
        if (UserScope.privileged()) return admin.getConnection();
        var connection = tenants.getConnection();
        try (var statement =
            connection.prepareStatement("SELECT set_config('mojie.user_id', ?, false)")) {
          var id = UserScope.id();
          statement.setString(1, id == null ? "" : id.toString());
          statement.execute();
          return connection;
        } catch (SQLException e) {
          connection.close();
          throw e;
        }
      }

      public Connection getConnection(String user, String password) throws SQLException {
        throw new SQLFeatureNotSupportedException();
      }
    };
  }
}
