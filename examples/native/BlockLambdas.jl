/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package nativeblock

object BlockLambdaApp {
    fn main(args: String[]): void {
        let values: Seq<Integer> = seq(1, 2, 3, 4)
        let factor = 2
        let mapped = values.map(x -> {
            let doubled = x * factor
            return doubled + 1
        })
        let filtered = mapped.filter(x -> {
            return x > 4
        })
        let total: int = filtered.fold(0, (acc, x) -> {
            let next = acc + x
            return next
        })
        println(filtered.join(", "))
        println("total=${total}")
    }
}
