// A jar with two entries the hosted Feature selects; the application reads one of them.
plugins { `java-library` }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
