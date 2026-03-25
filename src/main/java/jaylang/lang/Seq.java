/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public final class Seq<T> implements Iterable<T> {
    private final List<T> values;

    private Seq(List<T> values) {
        this.values = Collections.unmodifiableList(values);
    }

    @SafeVarargs
    public static <T> Seq<T> of(T... values) {
        List<T> items = new ArrayList<>();
        Collections.addAll(items, values);
        return new Seq<>(items);
    }

    public static <T> Seq<T> from(Iterable<? extends T> values) {
        List<T> items = new ArrayList<>();
        for (T value : values) {
            items.add(value);
        }
        return new Seq<>(items);
    }

    public static Seq<Integer> range(int startInclusive, int endExclusive) {
        List<Integer> items = new ArrayList<>();
        if (startInclusive <= endExclusive) {
            for (int i = startInclusive; i < endExclusive; i++) {
                items.add(i);
            }
        } else {
            for (int i = startInclusive; i > endExclusive; i--) {
                items.add(i);
            }
        }
        return new Seq<>(items);
    }

    public <R> Seq<R> map(Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "mapper");
        List<R> mapped = new ArrayList<>(values.size());
        for (T value : values) {
            mapped.add(mapper.apply(value));
        }
        return new Seq<>(mapped);
    }

    public Seq<T> filter(Predicate<? super T> predicate) {
        Objects.requireNonNull(predicate, "predicate");
        List<T> filtered = new ArrayList<>();
        for (T value : values) {
            if (predicate.test(value)) {
                filtered.add(value);
            }
        }
        return new Seq<>(filtered);
    }

    public <R> Seq<R> flatMap(Function<? super T, ? extends Iterable<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper");
        List<R> flattened = new ArrayList<>();
        for (T value : values) {
            Iterable<? extends R> iterable = mapper.apply(value);
            if (iterable == null) {
                continue;
            }
            for (R item : iterable) {
                flattened.add(item);
            }
        }
        return new Seq<>(flattened);
    }

    public <R> R fold(R identity, BiFunction<R, ? super T, R> reducer) {
        Objects.requireNonNull(reducer, "reducer");
        R current = identity;
        for (T value : values) {
            current = reducer.apply(current, value);
        }
        return current;
    }

    public Optional<T> reduce(BinaryOperator<T> reducer) {
        Objects.requireNonNull(reducer, "reducer");
        if (values.isEmpty()) {
            return Optional.empty();
        }
        T current = values.get(0);
        for (int i = 1; i < values.size(); i++) {
            current = reducer.apply(current, values.get(i));
        }
        return Optional.ofNullable(current);
    }

    public Seq<T> take(int count) {
        if (count <= 0) {
            return new Seq<>(List.of());
        }
        return new Seq<>(new ArrayList<>(values.subList(0, Math.min(count, values.size()))));
    }

    public Seq<T> drop(int count) {
        if (count <= 0) {
            return this;
        }
        if (count >= values.size()) {
            return new Seq<>(List.of());
        }
        return new Seq<>(new ArrayList<>(values.subList(count, values.size())));
    }

    public T first() {
        if (values.isEmpty()) {
            throw new IllegalStateException("Sequence is empty");
        }
        return values.get(0);
    }

    public T firstOrNull() {
        return values.isEmpty() ? null : values.get(0);
    }

    public int size() {
        return values.size();
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    public List<T> toList() {
        return new ArrayList<>(values);
    }

    public Set<T> toSet() {
        return new LinkedHashSet<>(values);
    }

    public String join(String delimiter) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(delimiter));
    }

    @Override
    public Iterator<T> iterator() {
        return values.iterator();
    }

    @Override
    public void forEach(Consumer<? super T> action) {
        values.forEach(action);
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
