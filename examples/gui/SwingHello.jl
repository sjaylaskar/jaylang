/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package gui

import jaylang.lang.JayGui

object SwingHello {
    fn main(args: String[]): void {
        if JayGui.isHeadless() {
            println("Headless environment - GUI example compiled successfully")
            return
        }
        JayGui.run(() -> {
            let label = JayGui.label("Hello from JayLang GUI")
            let button = JayGui.button("Click me", () -> label.setText("Clicked from JayLang"))
            let frame = JayGui.window("JayLang GUI", 360, 180)
            JayGui.add(frame, JayGui.stack2(label, button))
            JayGui.show(frame)
        })
    }
}
