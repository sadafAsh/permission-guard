package permissionguard;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Accepts a method that builds SQL from text that is not constant, after someone has made sure that
 * the text cannot be chosen by a user. The check trusts the SQL this method runs, returns, stores
 * and passes on. Put it on the method that builds the SQL, not on a shared one that runs it.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
public @interface DynamicSql {

    /** Why the SQL is safe, for reviewers: "the sort column comes from a fixed list". */
    String value();
}
