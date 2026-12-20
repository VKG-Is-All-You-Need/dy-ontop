import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;

final class BookingDatabase {
    public static void main(String[] args) throws Exception {
        try (var connection = DriverManager.getConnection(args[0], "postgres", System.getenv("DY_ACTION_JDBC_PASSWORD"));
             var statement = connection.createStatement()) {
            if (args.length > 1) {
                for (int index = 1; index < args.length; index++) {
                    statement.execute(Files.readString(Path.of(args[index])));
                }
                return;
            }
            String mode = System.getenv().getOrDefault("STUDIO_BOOKING_MODE", "booking");
            boolean staged = "staged".equals(mode);
            boolean durationChanged = "booking".equals(mode);
            int expected = Integer.parseInt(System.getenv().getOrDefault("STUDIO_BOOKING_MINUTES", "45"));
            try (var result = statement.executeQuery(
                    "SELECT status, duration, revision FROM app.bookings WHERE tenant_id = 'north' AND booking_id = 75")) {
                if (!result.next() || !(staged ? "REQUESTED" : "CONFIRMED").equals(result.getString(1))
                        || (durationChanged ? result.getInt(2) != expected : result.getObject(2) != null)
                        || result.getInt(3) != (staged ? 0 : 1)) {
                    throw new AssertionError("The booking state, duration or version did not match " + mode);
                }
            }
            try (var result = statement.executeQuery("SELECT count(*) FROM dy_action.success_audit")) {
                if (!result.next() || result.getInt(1) != (staged ? 0 : 1)) {
                    throw new AssertionError("Unexpected number of Action audits");
                }
            }
        }
    }
}
