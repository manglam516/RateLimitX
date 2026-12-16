package com.ratelimitx.apikey;

import java.security.Principal;
import java.util.regex.Pattern;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/keys")
class ApiKeyController {
    private final ApiKeyService keys;

    ApiKeyController(ApiKeyService keys) {
        this.keys = keys;
    }

    // Labels are returned on every metadata read. Reject accidental credential pastes.
    private static final Pattern CREDENTIAL = Pattern.compile("rlx_[A-Za-z0-9_-]{43}|[a-fA-F0-9]{64}");

    record CreateKey(JsonNode name) {
        String normalizedName() {
            // Require an actual JSON string instead of coercing a number to a label.
            String label = name != null && name.isString() ? name.asString().strip() : "";
            if (label.isBlank() || label.length() > 100 || label.codePoints().anyMatch(Character::isISOControl)
                    || CREDENTIAL.matcher(label).find()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            return label;
        }
    }

    @PostMapping
    ResponseEntity<ApiKeyService.CreatedKey> create(Principal owner, @RequestBody CreateKey request) {
        var created = keys.create(Long.parseLong(owner.getName()), request.normalizedName());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(created);
    }

    @GetMapping
    ApiKeyService.KeyPage list(Principal owner, @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "20") int size) {
        return keys.list(Long.parseLong(owner.getName()), page, size);
    }

    @GetMapping("/{id}")
    KeyMetadata get(Principal owner, @PathVariable long id) {
        return keys.get(Long.parseLong(owner.getName()), id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(Principal owner, @PathVariable long id) {
        keys.revoke(Long.parseLong(owner.getName()), id);
    }
}
