package demo;

import java.util.Set;

import javax.inject.Singleton;

import dagger.Component;

import demo.util.*;

@Singleton
@Component(modules = { AppModule.class, ExtraModule.class })
public interface AppComponent {

	Set<String> names();

	Set<PairSet.Pair<String, String>> pairs();

	Widget widget();

	WidgetService widgetService();

	Marker marker();

	default String helper() {
		return "ignored";
	}
}