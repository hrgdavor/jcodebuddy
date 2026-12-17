package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Preconditions;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import java.util.Set;
import javax.annotation.processing.Generated;

@ScopeMetadata
@QualifierMetadata
@DaggerGenerated
@Generated(
  value = "dagger.internal.codegen.ComponentProcessor",
  comments = "https://dagger.dev"
)
@SuppressWarnings({
  "unchecked",
  "rawtypes",
  "KotlinInternal",
  "KotlinInternalInJava",
  "cast",
  "deprecation",
  "nullness:initialization.field.uninitialized"
})
public final class DBModule_TagSetFactory implements Factory<Set<String>> {
  public DBModule_TagSetFactory() {
  }

  @Override
  public Set<String> get() {
    return tagSet();
  }

  public static DBModule_TagSetFactory create() {
    return new DBModule_TagSetFactory();
  }

  public static Set<String> tagSet() {
    return Preconditions.checkNotNullFromProvides(DBModule.tagSet());
  }
}
