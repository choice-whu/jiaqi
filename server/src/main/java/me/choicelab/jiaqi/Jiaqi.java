package me.choicelab.jiaqi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class Jiaqi {
  public static void main(String[] args) {
    var app = new SpringApplication(Jiaqi.class);
    if ("worker".equals(System.getenv("JIAQI_ROLE")))
      app.setWebApplicationType(org.springframework.boot.WebApplicationType.NONE);
    app.run(args);
  }
}
