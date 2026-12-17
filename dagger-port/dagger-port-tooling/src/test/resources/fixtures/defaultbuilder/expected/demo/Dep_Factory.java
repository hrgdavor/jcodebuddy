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
public final class Dep_Factory implements Factory<Dep> {
  @Override
  public Dep get() {
    return newInstance();
  }

  public static Dep_Factory create() {
    return InstanceHolder.INSTANCE;
  }

  public static Dep newInstance() {
    return new Dep();
  }

  private static final class InstanceHolder {
    static final Dep_Factory INSTANCE = new Dep_Factory();
  }
}
