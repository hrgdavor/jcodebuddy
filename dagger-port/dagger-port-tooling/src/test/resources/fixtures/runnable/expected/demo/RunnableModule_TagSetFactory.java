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
public final class RunnableModule_TagSetFactory implements Factory<Set<Tag>> {
  public RunnableModule_TagSetFactory() {
  }

  @Override
  public Set<Tag> get() {
    return tagSet();
  }

  public static RunnableModule_TagSetFactory create() {
    return new RunnableModule_TagSetFactory();
  }

  public static Set<Tag> tagSet() {
    return Preconditions.checkNotNullFromProvides(RunnableModule.tagSet());
  }
}
