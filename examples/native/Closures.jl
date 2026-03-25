/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package nativeclosures

fn scaled(values: Seq<Integer>, factor: Integer): String = values.map((x: Integer) -> x * factor).join(", ")

object ClosureApp {
    fn main(args: String[]): void {
        println(scaled(seq(1, 2, 3, 4), 3))
    }
}
