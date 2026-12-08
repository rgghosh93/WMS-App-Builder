package com.wms.marketplace.admins;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The marketplace's administrators: every one of them can add and remove the others. */
@RestController
@RequestMapping("/api/admins")
public class AdminController {

    private final Admins admins;

    AdminController(Admins admins) {
        this.admins = admins;
    }

    public record NewAdmin(@NotBlank(message = "Choose a user ID") String userId,
                           @NotBlank(message = "Enter their name") @Size(max = 100, message = "is too long") String name,
                           @NotBlank(message = "Choose a password") String password) {
    }

    @GetMapping
    public List<Admins.View> list() {
        return admins.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Admins.View add(@RequestAttribute(SignedIn.ATTRIBUTE) SignedIn by, @Valid @RequestBody NewAdmin body) {
        return admins.add(body.userId(), body.name(), body.password(), by.userId());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@RequestAttribute(SignedIn.ATTRIBUTE) SignedIn by, @PathVariable UUID id) {
        admins.remove(id, by);
    }
}
