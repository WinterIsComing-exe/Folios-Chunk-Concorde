import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Prints one line per execution sample: thread, then every frame, tab separated ("jfr print" truncates stacks). */
public class JfrStacks {
    public static void main(String[] args) throws Exception {
        try (RecordingFile file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                if (!event.getEventType().getName().equals("jdk.ExecutionSample") || event.getStackTrace() == null) continue;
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
