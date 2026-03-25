/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;

public final class JayGui {
    private JayGui() {
    }

    public static boolean isHeadless() {
        try {
            if (GraphicsEnvironment.isHeadless()) {
                return true;
            }
            Toolkit.getDefaultToolkit();
            return false;
        } catch (Throwable ex) {
            return true;
        }
    }

    public static void run(Runnable runnable) {
        SwingUtilities.invokeLater(runnable);
    }

    public static JFrame window(String title, int width, int height) {
        JFrame frame = new JFrame(title);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setPreferredSize(new Dimension(width, height));
        return frame;
    }

    public static JLabel label(String text) {
        return new JLabel(text);
    }

    public static JButton button(String text, Runnable action) {
        JButton button = new JButton(text);
        if (action != null) {
            button.addActionListener(event -> action.run());
        }
        return button;
    }

    public static JTextArea textArea(String text) {
        JTextArea area = new JTextArea(text == null ? "" : text, 8, 32);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        return area;
    }

    public static JScrollPane scroll(Component component) {
        return new JScrollPane(component);
    }

    public static JPanel stack(Component... components) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        if (components != null) {
            for (Component component : components) {
                if (component != null) {
                    panel.add(component);
                }
            }
        }
        return panel;
    }

    public static JPanel stack2(Component first, Component second) {
        return stack(first, second);
    }

    public static JPanel stack3(Component first, Component second, Component third) {
        return stack(first, second, third);
    }

    public static void add(JFrame frame, Component component) {
        frame.setContentPane(component instanceof JPanel panel ? panel : stack(component));
    }

    public static void show(JFrame frame) {
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }
}
