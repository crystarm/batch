package ru.tsarin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import ru.tsarin.db.PostgresTestConfiguration;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
class BatchApiApplicationIT {

    @Test
    void startsWithSpringMvc(@Autowired WebApplicationContext context) {
        assertThat(context.getBeansOfType(DispatcherServlet.class)).hasSize(1);
    }
}
