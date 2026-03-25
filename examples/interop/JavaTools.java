/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package interop;

public final class JavaTools {
    private JavaTools() {}

    public static String decorate(String value) {
        return "[" + value.toUpperCase() + "]";
    }
}
