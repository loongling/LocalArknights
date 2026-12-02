package com.hypergryph.arknights.asset;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

@RestController
@RequestMapping("/loongling/localark")
public class communityCDN {
    private static final Path EMOJI_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "images", "emojis")
                    .toAbsolutePath().normalize();

    private static final Path AVATAR_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "avatar")
                    .toAbsolutePath().normalize();

    private static final Path BG_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "bg")
                    .toAbsolutePath().normalize();

    private static final Path COVER_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "cover")
                    .toAbsolutePath().normalize();

    private static final Path MUSIC_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "music")
                    .toAbsolutePath().normalize();

    @GetMapping(value = "/emoji/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getEmoji(@PathVariable String fileName) {
        Path file = EMOJI_DIR.resolve(fileName).normalize();

        if (!file.startsWith(EMOJI_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/avatar/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getAvatar(@PathVariable String fileName) {
        Path file = AVATAR_DIR.resolve(fileName).normalize();

        if (!file.startsWith(AVATAR_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/bg/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getBackground(@PathVariable String fileName) {
        Path file = BG_DIR.resolve(fileName).normalize();

        if (!file.startsWith(BG_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/cover/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getCover(@PathVariable String fileName) {
        Path file = COVER_DIR.resolve(fileName).normalize();

        if (!file.startsWith(COVER_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/music/{fileName}", produces = "audio/mpeg")
    public ResponseEntity<Resource> getMusic(@PathVariable String fileName) {
        Path file = MUSIC_DIR.resolve(fileName).normalize();

        if (!file.startsWith(MUSIC_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("audio/mpeg"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }
}
