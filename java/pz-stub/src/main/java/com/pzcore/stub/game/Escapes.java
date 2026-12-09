package com.pzcore.stub.game;

/** Unescapes quoted values read from Steam VDF/ACF files and the GOG Galaxy JSON config. */
final class Escapes {
    private Escapes() {}

    /** Steam VDF/ACF quoting: a backslash quotes the following character literally. */
    static String vdf(String value) {
        return unescape(value, false);
    }

    /** JSON quoting: {@code \n}, {@code \r} and {@code \t} become control characters. */
    static String json(String value) {
        return unescape(value, true);
    }

    private static String unescape(String value, boolean json) {
        if (value.indexOf('\\') < 0) {
            return value;
        }
        var out = new StringBuilder(value.length());
        for (var i = 0; i < value.length(); i++) {
            var c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                out.append(c);
                continue;
            }
            var next = value.charAt(++i);
            out.append(
                    json
                            ? switch (next) {
                                case 'n' -> '\n';
                                case 'r' -> '\r';
                                case 't' -> '\t';
                                default -> next;
                            }
                            : next);
        }
        return out.toString();
    }
}
