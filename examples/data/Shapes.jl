/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package data

interface AreaLike {
    fn area(): int
}

record Box(width: int, height: int) implements AreaLike {
    fn area(): int = width * height
}

object ShapesApp {
    fn main(args: String[]): void {
        let box = Box(3, 4)
        println("area=${box.area()}")
    }
}
