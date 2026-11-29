package dev.inicia.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Splits a Windows command line, such as an UninstallString, into the program and its arguments. */
public final class CommandLines {

    private CommandLines() {
    }

    /**
     * The program and arguments the way Windows reads them. The program is read as CreateProcess
     * does: up to the closing quote when it's quoted, else up to the first ".exe" that ends a word,
     * since UninstallStrings are often unquoted paths with spaces in them
     * ({@code C:\Program Files\App\remove.exe /S}). The arguments are split as CommandLineToArgvW
     * splits them: backslashes are literal unless they come before a quote.
     *
     * @return empty when there's no program to be found
     */
    public static Optional<List<String>> split(String commandLine) {
        String s = commandLine.strip();
        if (s.isEmpty()) {
            return Optional.empty();
        }
        String program;
        int rest;
        if (s.charAt(0) == '"') {
            int close = s.indexOf('"', 1);
            if (close < 0) {
                return Optional.empty();
            }
            program = s.substring(1, close);
            rest = close + 1;
        } else {
            int exe = endOfExe(s);
            if (exe < 0) {
                int space = s.indexOf(' ');
                exe = space < 0 ? s.length() : space;
            }
            program = s.substring(0, exe);
            rest = exe;
        }
        if (program.isBlank()) {
            return Optional.empty();
        }
        List<String> argv = new ArrayList<>();
        argv.add(program.strip());
        argv.addAll(arguments(s.substring(rest)));
        return Optional.of(argv);
    }

    /** Where the first ".exe" followed by a space or the end finishes, or -1. */
    private static int endOfExe(String s) {
        String lower = s.toLowerCase(Locale.ROOT);
        for (int i = lower.indexOf(".exe"); i >= 0; i = lower.indexOf(".exe", i + 1)) {
            int end = i + 4;
            if (end == s.length() || Character.isWhitespace(s.charAt(end))) {
                return end;
            }
        }
        return -1;
    }

    /** Arguments split by CommandLineToArgvW's rules (the ones {@code Elevation.commandLine} writes). */
    static List<String> arguments(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder arg = new StringBuilder();
        boolean inArg = false;
        boolean quoted = false;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (!quoted && (c == ' ' || c == '\t')) {
                if (inArg) {
                    out.add(arg.toString());
                    arg.setLength(0);
                    inArg = false;
                }
                i++;
                continue;
            }
            inArg = true;
            if (c == '\\') {
                int n = 0;
                while (i < s.length() && s.charAt(i) == '\\') {
                    n++;
                    i++;
                }
                if (i < s.length() && s.charAt(i) == '"') {
                    arg.append("\\".repeat(n / 2));
                    if (n % 2 == 1) {
                        arg.append('"');
                        i++;
                    }
                } else {
                    arg.append("\\".repeat(n));
                }
                continue;
            }
            if (c == '"') {
                if (quoted && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                    arg.append('"');   // "" inside quotes: a literal quote
                    i += 2;
                    continue;
                }
                quoted = !quoted;
                i++;
                continue;
            }
            arg.append(c);
            i++;
        }
        if (inArg) {
            out.add(arg.toString());
        }
        return out;
    }
}
