package dev.ltp.control;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.test.context.jdbc.Sql;

/**
 * Runs every test of a {@code @Transactional} test class as {@code ltp_owner}, the owner of the tables. For
 * the tests of the schema itself (constraints, triggers): they write rows and try changes that the
 * application's role {@code ltp_app} is not even granted, so its "permission denied" would hide the rule
 * under test. {@code SET LOCAL} ends with the test's transaction, which is rolled back.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Sql(statements = "set local role ltp_owner")
public @interface AsDatabaseOwner {}
