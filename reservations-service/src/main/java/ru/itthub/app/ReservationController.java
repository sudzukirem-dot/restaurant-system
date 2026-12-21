package ru.itthub.app;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@RestController
public class ReservationController {

    private static final Logger log = LoggerFactory.getLogger(ReservationController.class);
    private static final String CACHE_KEY = "reservations:all";

    private static final RowMapper<Reservation> ROW = (rs, n) -> new Reservation(
            rs.getLong("id"), rs.getLong("visitor_id"), rs.getString("table_zone"),
            rs.getString("reserve_time"), rs.getInt("persons"), rs.getBoolean("confirmed"));

    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final RestClient people;
    private final RestClient notify;

    public ReservationController(JdbcTemplate db, StringRedisTemplate redis, ObjectMapper json,
                                 @Value("${app.people-url}") String peopleUrl,
                                 @Value("${app.notify-url}") String notifyUrl) {
        this.db = db;
        this.redis = redis;
        this.json = json;
        this.people = RestClient.create(peopleUrl);
        this.notify = RestClient.create(notifyUrl);
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok", "service", "reservations-service");
    }

    @GetMapping("/reservations")
    public ResponseEntity<List<Reservation>> all() throws Exception {
        String cached = redis.opsForValue().get(CACHE_KEY);
        if (cached != null) {
            List<Reservation> list = json.readValue(cached, new TypeReference<List<Reservation>>() {});
            return ResponseEntity.ok().header("X-Cache", "HIT").body(list);
        }
        List<Reservation> list = db.query("SELECT * FROM reservations ORDER BY id", ROW);
        redis.opsForValue().set(CACHE_KEY, json.writeValueAsString(list), Duration.ofSeconds(30));
        return ResponseEntity.ok().header("X-Cache", "MISS").body(list);
    }

    @GetMapping("/reservations/{id}")
    public ResponseEntity<Reservation> one(@PathVariable("id") long id) {
        List<Reservation> found = db.query("SELECT * FROM reservations WHERE id = ?", ROW, id);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(found.get(0));
    }

    @PostMapping("/reservations")
    public ResponseEntity<?> create(@RequestBody ReservationInput in) {
        if (in.tableZone() == null || in.tableZone().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "tableZone обязателен"));
        }
        try {
            people.get().uri("/visitors/{id}", in.visitorId()).retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.NotFound e) {
            return ResponseEntity.badRequest().body(Map.of("error", "посетитель не найден: " + in.visitorId()));
        } catch (RestClientException e) {
            log.error("Сервис visitors-service недоступен: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "visitors-service недоступен"));
        }
        Long id = db.queryForObject(
                "INSERT INTO reservations (visitor_id, table_zone, reserve_time, persons, confirmed) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class, in.visitorId(), in.tableZone(), in.reserveTime(), in.persons(), in.confirmed());
        redis.delete(CACHE_KEY);
        sendNotification("Новая запись — бронь столика #" + id + ": " + in.tableZone() + " (посетитель id=" + in.visitorId() + ")");
        log.info("Сохранено: бронь столика, id={}", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(new Reservation(id, in.visitorId(), in.tableZone(), in.reserveTime(), in.persons(), in.confirmed()));
    }

    @PutMapping("/reservations/{id}")
    public ResponseEntity<?> update(@PathVariable("id") long id, @RequestBody ReservationInput in) {
        int rows = db.update("UPDATE reservations SET visitor_id = ?, table_zone = ?, reserve_time = ?, persons = ?, confirmed = ? WHERE id = ?",
                in.visitorId(), in.tableZone(), in.reserveTime(), in.persons(), in.confirmed(), id);
        if (rows == 0) {
            return ResponseEntity.notFound().build();
        }
        redis.delete(CACHE_KEY);
        return ResponseEntity.ok(new Reservation(id, in.visitorId(), in.tableZone(), in.reserveTime(), in.persons(), in.confirmed()));
    }

    @DeleteMapping("/reservations/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") long id) {
        int rows = db.update("DELETE FROM reservations WHERE id = ?", id);
        if (rows == 0) {
            return ResponseEntity.notFound().build();
        }
        redis.delete(CACHE_KEY);
        sendNotification("Удалено: бронь столика #" + id);
        return ResponseEntity.noContent().build();
    }

    private void sendNotification(String text) {
        try {
            notify.post().uri("/notify")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("message", text))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("Уведомление не отправлено: {}", e.getMessage());
        }
    }
}
