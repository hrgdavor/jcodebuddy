package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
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
public final class Tag_Factory implements Factory<Tag> {
  @Override
  public Tag get() {
    return newInstance();
  }

  public static Tag_Factory create() {
    return InstanceHolder.INSTANCE;
  }

  public static Tag newInstance() {
    return new Tag();
  }

  private static final class InstanceHolder {
    static final Tag_Factory INSTANCE = new Tag_Factory();
  }
}
