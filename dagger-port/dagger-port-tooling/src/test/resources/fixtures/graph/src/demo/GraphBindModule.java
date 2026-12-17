package demo;

import javax.inject.Singleton;

import dagger.Binds;
import dagger.Module;

@Module
public abstract class GraphBindModule {

	@Binds @Singleton
	abstract Marker bindMarker(MarkerImpl impl);
}