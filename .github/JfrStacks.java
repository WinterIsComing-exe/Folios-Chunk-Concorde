import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Prints one line per execution sample: thread, then every frame, tab separated ("jfr print" truncates stacks). */
public class JfrStacks {
    public static void main(String[] args) throws Exception {
        // With "alloc" as the second argument: one line per allocation sample, class, bytes, then frames.
        boolean alloc = args.length > 1 && args[1].equals("alloc");
        String wanted = alloc ? "jdk.ObjectAllocationSample" : "jdk.ExecutionSample";
        try (RecordingFile file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                if (!event.getEventType().getName().equals(wanted) || event.getStackTrace() == null) continue;
                if (alloc) {
                    StringBuilder line = new StringBuilder(event.getClass("objectClass").getName())
                            .append('\t').append(event.getLong("weight"));
                    for (RecordedFrame frame : event.getStackTrace().getFrames()) {
                        line.append('\t').append(frame.getMethod().getType().getName()).append('#')
                                .append(frame.getMethod().getName());
                    }
                    System.out.println(line);
                    continue;
                }
                var thread = event.getThread("sampledThread");
                List<String> out = new ArrayList<>();
                out.add(thread == null || thread.getJavaName() == null ? "?" : thread.getJavaName());
                for (RecordedFrame frame : event.getStackTrace().getFrames()) {
                    out.add(frame.getMethod().getType().getName() + "#" + frame.getMethod().getName());
                }
                System.out.println(String.join("\t", out));
            }
        }
    }
}
