package com.mojie.provider.api;

import com.mojie.provider.model.ProviderSettings;
import com.mojie.provider.service.ProviderService;
import com.mojie.provider.service.port.ProviderConnectionTester;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/providers")
public final class ProviderController {
  private final ProviderService providers;
  private final ProviderConnectionTester connectionTester;

  public ProviderController(ProviderService providers, ProviderConnectionTester connectionTester) {
    this.providers = providers;
    this.connectionTester = connectionTester;
  }

  @GetMapping
  public Object list() {
    return Map.of("data", providers.list());
  }

  @PostMapping
  public Object create(@RequestBody ProviderSettings input) {
    return Map.of("data", providers.save(null, input));
  }

  @PutMapping("/{id}")
  public Object update(@PathVariable UUID id, @RequestBody ProviderSettings input) {
    return Map.of("data", providers.save(id, input));
  }

  @PostMapping("/{id}/default")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void activate(@PathVariable UUID id) {
    providers.activate(id);
  }

  @PostMapping("/{id}/test")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void test(@PathVariable UUID id) {
    connectionTester.test(id);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(@PathVariable UUID id) {
    providers.remove(id);
  }
}
