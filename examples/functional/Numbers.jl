/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package functional

fn describe(values: Seq<Integer>): String = values.map((x: Integer) -> x * 2).filter((x: Integer) -> x > 4).join(", ")

object NumbersApp {
    fn main(args: String[]): void {
        let values = seq(1, 2, 3, 4, 5)
        println(describe(values))
        for n in range(1, 4) {
            println("n=${n}")
        }
    }
}
