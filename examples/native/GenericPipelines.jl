/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package nativegeneric

object GenericPipelinesApp {
    fn main(args: String[]): void {
        let labels = seq(1, 2, 3).map(x -> { return "n=${x}" })
        let first = labels.first()
        let total = seq(1, 2, 3).fold(0, (acc, x) -> { return acc + x })
        println(first)
        println("len=${first.length()}")
        println("total=${total}")
    }
}
