package ru.tsarin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class BatchApiApplicationTest {

    @Test
    void startsWithSpringMvc(@Autowired WebApplicationContext context) {
        assertThat(context.getBeansOfType(DispatcherServlet.class)).hasSize(1);
    }
}
