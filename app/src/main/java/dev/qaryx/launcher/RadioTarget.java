package dev.qaryx.launcher;

import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

final class RadioTarget {
    static boolean apply(boolean target, BooleanSupplier current, Predicate<Boolean> change) {
        return current.getAsBoolean() == target || change.test(target);
    }
}
