// Mirror of build.gradle (Groovy DSL), kept in sync manually; the Groovy file is the applied one.
plugins {
    java
}

dependencies {
    api("org.apache.poi:poi-ooxml:5.4.1")
    api("org.apache.commons:commons-csv:1.14.1")
    api("org.slf4j:slf4j-api")
}
