package io.github.reporting.server;

import static java.lang.annotation.ElementType.TYPE;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/** The whole server with a real MongoDB. All classes with this annotation share one server and database. */
@Target(TYPE)
@Retention(RUNTIME)
@SpringBootTest(properties = "report.api-keys=" + ServerTest.API_KEY)
@AutoConfigureMockMvc
@Import(MongoTestConfiguration.class)
public @interface ServerTest {

    String API_KEY = "test-key";
}
