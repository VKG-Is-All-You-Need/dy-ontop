CREATE SCHEMA app;
CREATE TABLE app.bookings (
    tenant_id VARCHAR NOT NULL,
    booking_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    title VARCHAR NOT NULL,
    status VARCHAR NOT NULL,
    duration INTEGER,
    PRIMARY KEY (tenant_id, booking_id)
);
INSERT INTO app.bookings VALUES ('north', 75, 0, 'Panel rehearsal', 'REQUESTED', NULL);
INSERT INTO app.bookings VALUES ('north', 76, 0, 'Closed rehearsal', 'CANCELLED', NULL);
