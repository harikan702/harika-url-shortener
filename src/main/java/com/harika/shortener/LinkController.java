package com.harika.shortener;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "Links")
class LinkController {
    record CreateLink(@NotBlank @Size(max = 2048) String destination, String alias, Instant expiresAt) { }
    private final LinkService links;
    LinkController(LinkService links) { this.links = links; }

    @PostMapping("/api/links")
    @Operation(summary = "Create a short link")
    ResponseEntity<LinkService.Link> create(@Valid @RequestBody CreateLink request) {
        var link = links.create(request.destination(), request.alias(), request.expiresAt());
        return ResponseEntity.created(URI.create("/api/links/" + link.code())).body(link);
    }

    @GetMapping("/api/links/{code}")
    @Operation(summary = "Read metadata and aggregate click analytics")
    LinkService.Link get(@PathVariable String code) { return links.get(code); }

    @DeleteMapping("/api/links/{code}")
    @Operation(summary = "Disable a link")
    ResponseEntity<Void> disable(@PathVariable String code) {
        links.disable(code);
        return ResponseEntity.noContent().build();
    }

    @RequestMapping(value = "/s/{code}", method = {RequestMethod.GET, RequestMethod.HEAD})
    @Operation(summary = "Redirect; HEAD does not count a click", security = {})
    ResponseEntity<Void> redirect(@PathVariable String code, jakarta.servlet.http.HttpServletRequest request) {
        return ResponseEntity.status(302).location(links.resolve(code, !"HEAD".equals(request.getMethod())))
                .cacheControl(CacheControl.noStore()).build();
    }
}
