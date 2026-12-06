package com.mojie.provider;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/providers")
public final class ProviderController {
  private final Providers providers;
  private final ProviderRuntime runtime;

  public ProviderController(Providers providers, ProviderRuntime runtime) {
    this.providers = providers;
    this.runtime = runtime;
  }

  @GetMapping
  public Object list() {
    return Map.of("data", providers.list());
  }

  @PostMapping
  public Object create(@RequestBody Providers.Input input) {
    return Map.of("data", providers.save(null, input));
  }

  @PutMapping("/{id}")
  public Object update(@PathVariable UUID id, @RequestBody Providers.Input input) {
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
    runtime.test(id);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(@PathVariable UUID id) {
    providers.remove(id);
  }
}
