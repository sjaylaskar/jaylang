/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package demo

class Hello(name: String) {
    fn greet(target: String): String = "Hello ${target} from ${name}!"

    static fn main(args: String[]): void {
        let hello = Hello("JayLang")
        println(hello.greet("the JVM"))
    }
}
