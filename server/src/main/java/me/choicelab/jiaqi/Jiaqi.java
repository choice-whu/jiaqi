package me.choicelab.jiaqi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class Jiaqi {
  public static void main(String[] args) {
    SpringApplication.run(Jiaqi.class, args);
  }
}
