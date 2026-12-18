CREATE SCHEMA app;
CREATE TABLE app.rooms (
    tenant_id VARCHAR NOT NULL,
    room_id BIGINT NOT NULL,
    name VARCHAR NOT NULL,
    PRIMARY KEY (tenant_id, room_id)
);
CREATE TABLE app.bookings (
    tenant_id VARCHAR NOT NULL,
    booking_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    title VARCHAR NOT NULL,
    status VARCHAR NOT NULL,
    duration INTEGER,
    room_id BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, booking_id),
    CONSTRAINT scheduled_in FOREIGN KEY (tenant_id, room_id) REFERENCES app.rooms (tenant_id, room_id)
);
INSERT INTO app.rooms VALUES ('north', 10, 'Studio A');
INSERT INTO app.bookings VALUES ('north', 75, 0, 'Panel rehearsal', 'REQUESTED', NULL, 10);
INSERT INTO app.bookings VALUES ('north', 76, 0, 'Closed rehearsal', 'CANCELLED', NULL, 10);
