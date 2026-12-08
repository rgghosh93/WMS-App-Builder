package com.wms.marketplace.environments;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.wms.marketplace.admins.SignedIn;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Customer environments and their change requests. Read only, as far as the environments go. */
@RestController
public class EnvironmentController {

    private final Environments environments;

    EnvironmentController(Environments environments) {
        this.environments = environments;
    }

    /** @param key the environment's WMS_MARKETPLACE_KEY; when changing one, blank keeps the key it has */
    public record Registration(@NotBlank(message = "Enter the customer") @Size(max = 100, message = "is too long") String customer,
                               @NotBlank(message = "Name the environment") @Size(max = 100, message = "is too long") String name,
                               @NotBlank(message = "Enter its address") @Size(max = 300, message = "is too long") String url,
                               @Size(max = 200, message = "is too long") String key) {
    }

    @GetMapping("/api/environments")
    public List<Environments.View> list() {
        return environments.list();
    }

    @PostMapping("/api/environments")
    @ResponseStatus(HttpStatus.CREATED)
    public Environments.View add(@RequestAttribute(SignedIn.ATTRIBUTE) SignedIn by, @Valid @RequestBody Registration body) {
        return environments.add(body.customer(), body.name(), body.url(), body.key(), by.userId());
    }

    @GetMapping("/api/environments/{id}")
    public Environments.View get(@PathVariable UUID id) {
        return environments.view(id);
    }

    @PutMapping("/api/environments/{id}")
    public Environments.View change(@PathVariable UUID id, @Valid @RequestBody Registration body) {
        return environments.change(id, body.customer(), body.name(), body.url(), body.key());
    }

    @DeleteMapping("/api/environments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID id) {
        environments.remove(id);
    }

    /** Reads the environment's change requests again now. */
    @PostMapping("/api/environments/{id}/sync")
    public Environments.View sync(@PathVariable UUID id) {
        return environments.sync(id);
    }

    @GetMapping("/api/environments/{id}/changes")
    public List<Environments.Line> changes(@PathVariable UUID id) {
        return environments.changes(id);
    }

    @GetMapping("/api/changes/{id}")
    public Environments.Detail change(@PathVariable UUID id) {
        return environments.change(id);
    }
}
