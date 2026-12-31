package permissionguard;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On one class, usually the main class: the only kinds of access that the whole application may
 * use, on every thread and in every library. {@link AllowOnly} narrows it for a class or method.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ApplicationAllows {

    Permission[] value();
}
