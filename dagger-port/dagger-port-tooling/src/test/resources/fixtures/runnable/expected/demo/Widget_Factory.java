package demo;

import dagger.Lazy;
import dagger.internal.DaggerGenerated;
import dagger.internal.DoubleCheck;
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
public final class Widget_Factory implements Factory<Widget> {
  private final Provider<OrgContext> orgContextProvider;

  private final Provider<NamedThing> namedThingProvider;

  public Widget_Factory(Provider<OrgContext> orgContextProvider, Provider<NamedThing> namedThingProvider) {
    this.orgContextProvider = orgContextProvider;
    this.namedThingProvider = namedThingProvider;
  }

  @Override
  public Widget get() {
    return newInstance(orgContextProvider.get(), DoubleCheck.lazy(namedThingProvider));
  }

  public static Widget_Factory create(javax.inject.Provider<OrgContext> orgContextProvider, javax.inject.Provider<NamedThing> namedThingProvider) {
    return new Widget_Factory(Providers.asDaggerProvider(orgContextProvider), Providers.asDaggerProvider(namedThingProvider));
  }

  public static Widget_Factory create(Provider<OrgContext> orgContextProvider, Provider<NamedThing> namedThingProvider) {
    return new Widget_Factory(orgContextProvider, namedThingProvider);
  }

  public static Widget newInstance(OrgContext orgContext, Lazy<NamedThing> lazyNamedThing) {
    return new Widget(orgContext, lazyNamedThing);
  }
}
