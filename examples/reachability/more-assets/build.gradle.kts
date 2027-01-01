// A second jar with an entry of the same path as one in :assets; the class path order decides.
plugins { `java-library` }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
