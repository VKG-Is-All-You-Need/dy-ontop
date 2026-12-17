package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

final class StudioRun {
    private final OutputStream output;
    private final long started = System.nanoTime();

    StudioRun(OutputStream output) {
        this.output = output;
    }

    interface Work<T> {
        T execute() throws Exception;
    }

    <T> T step(String id, String label, Work<T> work) throws Exception {
        long begin = System.nanoTime();
        var event = StudioServer.JSON.createObjectNode().put("type", "step").put("id", id).put("label", label);
        send(event.put("status", "running"));
        T result;
        try {
            result = work.execute();
        } catch (Exception error) {
            send(event.put("status", "failed").put("milliseconds", elapsed(begin)).put("detail", message(error)));
            throw error;
        }
        send(event.put("status", "passed").put("milliseconds", elapsed(begin)));
        return result;
    }

    void finish(ObjectNode result) throws IOException {
        send(result.put("type", "result").put("milliseconds", elapsed(started)));
    }

    void failed(Exception error) throws IOException {
        finish(StudioServer.JSON.createObjectNode().put("ok", false).put("message", message(error)));
    }

    private void send(ObjectNode event) throws IOException {
        output.write(StudioServer.JSON.writeValueAsBytes(event));
        output.write('\n');
        output.flush();
    }

    private static long elapsed(long begin) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
    }

    private static String message(Exception exception) {
        String text = exception.getMessage();
        if (text == null || text.isBlank()) return exception.getClass().getSimpleName();
        return text.substring(0, Math.min(text.length(), 1400));
    }
}
