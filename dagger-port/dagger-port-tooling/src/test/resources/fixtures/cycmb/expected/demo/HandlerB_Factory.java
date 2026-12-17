package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Provider;
import dagger.internal.Providers;
import dagger.internal.QualifierMetadata;
import dagger.internal.ScopeMetadata;
import javax.annotation.processing.Generated;

@ScopeMetadata("javax.inject.Singleton")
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
public final class HandlerB_Factory implements Factory<HandlerB> {
  private final Provider<Tag> tagProvider;

  public HandlerB_Factory(Provider<Tag> tagProvider) {
    this.tagProvider = tagProvider;
  }

  @Override
  public HandlerB get() {
    return newInstance(tagProvider.get());
  }

  public static HandlerB_Factory create(javax.inject.Provider<Tag> tagProvider) {
    return new HandlerB_Factory(Providers.asDaggerProvider(tagProvider));
  }

  public static HandlerB_Factory create(Provider<Tag> tagProvider) {
    return new HandlerB_Factory(tagProvider);
  }

  public static HandlerB newInstance(Tag tag) {
    return new HandlerB(tag);
  }
}
