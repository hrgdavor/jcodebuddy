package demo;

import dagger.internal.DaggerGenerated;
import dagger.internal.Factory;
import dagger.internal.Provider;
import dagger.internal.Providers;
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
public final class Service_Factory implements Factory<Service> {
  private final Provider<Tag> tagProvider;

  public Service_Factory(Provider<Tag> tagProvider) {
    this.tagProvider = tagProvider;
  }

  @Override
  public Service get() {
    return newInstance(tagProvider.get());
  }

  public static Service_Factory create(javax.inject.Provider<Tag> tagProvider) {
    return new Service_Factory(Providers.asDaggerProvider(tagProvider));
  }

  public static Service_Factory create(Provider<Tag> tagProvider) {
    return new Service_Factory(tagProvider);
  }

  public static Service newInstance(Tag tag) {
    return new Service(tag);
  }
}
