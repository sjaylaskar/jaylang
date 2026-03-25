/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package demo.privatecheck

class PrivateMath {
    private fn double(x: int): int = x * 2

    fn total(): int = double(21)

    static fn main(args: String[]): void {
        println(PrivateMath().total())
    }
}
