package com.mojie;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class MojieApplication {
  public static void main(String[] args) throws java.io.IOException {
    if (args.length == 1 && args[0].equals("--import-legacy-provider")) {
      com.mojie.provider.LegacyProviderImport.run(System.getenv());
      return;
    }
    if (args.length == 1 && args[0].equals("--hash-password")) {
      var console = System.console();
      if (console == null)
        throw new IllegalStateException("Run --hash-password in an interactive terminal");
      char[] password = console.readPassword("账号密码: ");
      try {
        if (password == null || password.length == 0 || password.length > 1024)
          throw new IllegalArgumentException("Password length must be between 1 and 1024");
        console.printf(
            "%s%n",
            org.springframework.security.crypto.argon2.Argon2PasswordEncoder
                .defaultsForSpringSecurity_v5_8()
                .encode(java.nio.CharBuffer.wrap(password)));
      } finally {
        if (password != null) java.util.Arrays.fill(password, (char) 0);
      }
      return;
    }
    SpringApplication.run(MojieApplication.class, args);
  }
}
