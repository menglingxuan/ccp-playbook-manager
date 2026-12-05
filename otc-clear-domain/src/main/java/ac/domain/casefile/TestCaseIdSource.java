package ac.domain.casefile;

/** Where the test case id came from. */
public enum TestCaseIdSource {
    /** Derived from the business record id, so two identical rows would share it. */
    GENERATED,
    /** Rewritten by the clone feature, which names every copy. */
    CLONE
}
