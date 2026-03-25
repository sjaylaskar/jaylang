/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package interop

class JayGreeter(prefix: String) {
    fn greet(name: String): String = JavaTools.decorate("${prefix} ${name}")
}

object JayApp {
    fn main(args: String[]): void {
        let greeter = JayGreeter("Hello")
        println(greeter.greet("Java"))
        println(JavaCaller.callJay())
    }
}
