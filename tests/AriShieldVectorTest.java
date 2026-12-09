package org.telegram.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.telegram.ui.AriGuardMessage.Level;
import org.telegram.ui.AriGuardMessage.Signal;

public final class AriShieldVectorTest {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected path to ARISHIELD_TEST_VECTORS.tsv");
        }
        List<String> lines = Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8);
        if (lines.isEmpty() || !lines.get(0).equals("id\\texpected_level\\texpected_signals\\ttext")) {
            throw new AssertionError("Invalid AriShield vector header");
        }
        Set<String> seen = new HashSet<>();
        int count = 0;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] fields = line.split("\\t", 4);
            if (fields.length != 4 || !seen.add(fields[0])) {
                throw new AssertionError("Invalid or duplicate vector at line " + (i + 1));
            }
            Level expectedLevel = Level.valueOf(fields[1]);
            EnumSet<Signal> expectedSignals = EnumSet.noneOf(Signal.class);
            if (!fields[2].equals("-")) {
                for (String signal : fields[2].split(",")) {
                    expectedSignals.add(Signal.valueOf(signal));
                }
            }
            AriGuardMessage.Result actual = AriGuardMessage.inspect(fields[3]);
            if (actual.level != expectedLevel || !actual.signals.equals(expectedSignals)) {
                throw new AssertionError(fields[0] + " mismatch: expected " + expectedLevel + " "
                    + expectedSignals + ", got " + actual.level + " " + actual.signals);
            }
            count++;
        }
        if (count < 15) throw new AssertionError("AriShield shared vector set is incomplete: " + count);
        System.out.println(count + " shared AriShield vectors passed");
    }
}
