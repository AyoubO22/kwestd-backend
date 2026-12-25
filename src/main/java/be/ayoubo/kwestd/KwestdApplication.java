package be.ayoubo.kwestd;

import java.util.Arrays;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
@ConfigurationPropertiesScan
public class KwestdApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(KwestdApplication.class, args);
        if (Arrays.asList(context.getEnvironment().getActiveProfiles()).contains("job")) {
            System.exit(SpringApplication.exit(context));
        }
    }
}
