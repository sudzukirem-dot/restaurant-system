package ru.itthub.app;

public record Reservation(long id, long visitorId, String tableZone, String reserveTime, int persons, boolean confirmed) {
}
