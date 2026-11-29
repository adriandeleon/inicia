package dev.inicia.engine;

import java.io.IOException;
import java.nio.file.Path;

/** Checks a file's Authenticode signature. */
public interface SignatureCheck {

    /**
     * @param valid   the signature is present, intact, and chains to a trusted root
     * @param subject the signing certificate's subject ({@code CN=Mozilla Corporation, O=...}), or ""
     * @param status  Windows' own word for it ({@code Valid}, {@code NotSigned}, {@code HashMismatch})
     */
    record Result(boolean valid, String subject, String status) {

        /** The subject's common name (CN), read as {@link #signedBy} reads it; empty when it has none. */
        public java.util.Optional<String> commonName() {
            return attributes(subject).stream().filter(a -> a[0].equalsIgnoreCase("CN")).map(a -> a[1])
                    .filter(v -> !v.isEmpty()).findFirst();
        }

        /** Whether the subject's CN or O is exactly {@code signer}, ignoring case. */
        public boolean signedBy(String signer) {
            for (String[] attribute : attributes(subject)) {
                String key = attribute[0];
                if ((key.equalsIgnoreCase("CN") || key.equalsIgnoreCase("O")) && attribute[1].equalsIgnoreCase(signer)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * The subject's attributes as (type, value) pairs, read the way .NET writes a distinguished
         * name: "CN=Example, O=\"Example, Inc.\", C=US", where a value with a comma, plus or quote is
         * quoted and a quote inside one is doubled. Splitting on commas alone would let a certificate
         * for CN="Evil, O=Mozilla Corporation" pass for Mozilla's.
         */
        public static java.util.List<String[]> attributes(String subject) {
            java.util.List<String[]> out = new java.util.ArrayList<>();
            int i = 0;
            int n = subject.length();
            while (i < n) {
                int eq = subject.indexOf('=', i);
                if (eq < 0) {
                    break;
                }
                String key = subject.substring(i, eq).strip();
                i = eq + 1;
                while (i < n && subject.charAt(i) == ' ') {
                    i++;
                }
                StringBuilder value = new StringBuilder();
                if (i < n && subject.charAt(i) == '"') {
                    for (i++; i < n; i++) {
                        char c = subject.charAt(i);
                        if (c == '"') {
                            if (i + 1 < n && subject.charAt(i + 1) == '"') {
                                value.append('"');
                                i++;
                            } else {
                                i++;
                                break;
                            }
                        } else {
                            value.append(c);
                        }
                    }
                    // anything between the closing quote and the separator isn't part of the value
                    while (i < n && subject.charAt(i) != ',' && subject.charAt(i) != '+') {
                        i++;
                    }
                } else {
                    while (i < n && subject.charAt(i) != ',' && subject.charAt(i) != '+') {
                        value.append(subject.charAt(i++));
                    }
                }
                out.add(new String[]{key, value.toString().strip()});
                i++; // the separator
            }
            return out;
        }
    }

    Result check(Path file) throws IOException, InterruptedException;
}
