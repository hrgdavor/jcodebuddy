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
public final class HandlerA_Factory implements Factory<HandlerA> {
  private final Provider<Tag> tagProvider;

  public HandlerA_Factory(Provider<Tag> tagProvider) {
    this.tagProvider = tagProvider;
  }

  @Override
  public HandlerA get() {
    return newInstance(tagProvider.get());
  }

  public static HandlerA_Factory create(javax.inject.Provider<Tag> tagProvider) {
    return new HandlerA_Factory(Providers.asDaggerProvider(tagProvider));
  }

  public static HandlerA_Factory create(Provider<Tag> tagProvider) {
    return new HandlerA_Factory(tagProvider);
  }

  public static HandlerA newInstance(Tag tag) {
    return new HandlerA(tag);
  }
}
