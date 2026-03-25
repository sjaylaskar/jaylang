/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package interop;

public final class JavaCaller {
    private JavaCaller() {}

    public static String callJay() {
        JayGreeter greeter = new JayGreeter("Hi");
        return greeter.greet("from Java");
    }

    public static void main(String[] args) {
        System.out.println(callJay());
    }
}
