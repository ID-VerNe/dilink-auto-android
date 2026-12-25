package com.dilinkauto.client.service;

import android.content.pm.PackageManager;

/** Minimal test stub implementing all abstract PackageManager methods with UnsupportedOperationException. */
@SuppressWarnings("deprecation")
abstract class StubPackageManager extends PackageManager {
    protected java.util.List<android.content.pm.ResolveInfo> onQueryIntentActivities(int flags) {
        throw new UnsupportedOperationException();
    }

    protected int onGetComponentEnabledSetting() {
        throw new UnsupportedOperationException();
    }

    protected android.content.pm.PackageInfo onGetPackageInfo(String packageName, int flags) {
        throw new UnsupportedOperationException();
    }

    @Override public android.content.pm.PackageInfo getPackageInfo(java.lang.String a0, int a1) { return onGetPackageInfo(a0, a1); }
    @Override public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.lang.String[] currentToCanonicalPackageNames(java.lang.String[] a0) { throw new UnsupportedOperationException(); }
    @Override public java.lang.String[] canonicalToCurrentPackageNames(java.lang.String[] a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.Intent getLaunchIntentForPackage(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.Intent getLeanbackLaunchIntentForPackage(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public int[] getPackageGids(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public int[] getPackageGids(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public int getPackageUid(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.PermissionInfo getPermissionInfo(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.PermissionInfo> queryPermissionsByGroup(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.PermissionGroupInfo getPermissionGroupInfo(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.PermissionGroupInfo> getAllPermissionGroups(int a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ApplicationInfo getApplicationInfo(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ActivityInfo getActivityInfo(android.content.ComponentName a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ActivityInfo getReceiverInfo(android.content.ComponentName a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ServiceInfo getServiceInfo(android.content.ComponentName a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ProviderInfo getProviderInfo(android.content.ComponentName a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.PackageInfo> getInstalledPackages(int a0) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.PackageInfo> getPackagesHoldingPermissions(java.lang.String[] a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public int checkPermission(java.lang.String a0, java.lang.String a1) { throw new UnsupportedOperationException(); }
    @Override public boolean isPermissionRevokedByPolicy(java.lang.String a0, java.lang.String a1) { throw new UnsupportedOperationException(); }
    @Override public boolean addPermission(android.content.pm.PermissionInfo a0) { throw new UnsupportedOperationException(); }
    @Override public boolean addPermissionAsync(android.content.pm.PermissionInfo a0) { throw new UnsupportedOperationException(); }
    @Override public void removePermission(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public int checkSignatures(java.lang.String a0, java.lang.String a1) { throw new UnsupportedOperationException(); }
    @Override public int checkSignatures(int a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.lang.String[] getPackagesForUid(int a0) { throw new UnsupportedOperationException(); }
    @Override public java.lang.String getNameForUid(int a0) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.ApplicationInfo> getInstalledApplications(int a0) { throw new UnsupportedOperationException(); }
    @Override public boolean isInstantApp() { throw new UnsupportedOperationException(); }
    @Override public boolean isInstantApp(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public int getInstantAppCookieMaxBytes() { throw new UnsupportedOperationException(); }
    @Override public byte[] getInstantAppCookie() { throw new UnsupportedOperationException(); }
    @Override public void clearInstantAppCookie() { throw new UnsupportedOperationException(); }
    @Override public void updateInstantAppCookie(byte[] a0) { throw new UnsupportedOperationException(); }
    @Override public java.lang.String[] getSystemSharedLibraryNames() { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.SharedLibraryInfo> getSharedLibraries(int a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ChangedPackages getChangedPackages(int a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.FeatureInfo[] getSystemAvailableFeatures() { throw new UnsupportedOperationException(); }
    @Override public boolean hasSystemFeature(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public boolean hasSystemFeature(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ResolveInfo resolveActivity(android.content.Intent a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentActivities(android.content.Intent a0, int a1) { return onQueryIntentActivities(a1); }
    @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentActivityOptions(android.content.ComponentName a0, android.content.Intent[] a1, android.content.Intent a2, int a3) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.ResolveInfo> queryBroadcastReceivers(android.content.Intent a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ResolveInfo resolveService(android.content.Intent a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentServices(android.content.Intent a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.ResolveInfo> queryIntentContentProviders(android.content.Intent a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.ProviderInfo resolveContentProvider(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.ProviderInfo> queryContentProviders(java.lang.String a0, int a1, int a2) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.InstrumentationInfo getInstrumentationInfo(android.content.ComponentName a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.InstrumentationInfo> queryInstrumentation(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getDrawable(java.lang.String a0, int a1, android.content.pm.ApplicationInfo a2) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getActivityIcon(android.content.ComponentName a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getActivityIcon(android.content.Intent a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getActivityBanner(android.content.ComponentName a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getActivityBanner(android.content.Intent a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getDefaultActivityIcon() { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getApplicationIcon(android.content.pm.ApplicationInfo a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getApplicationIcon(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getApplicationBanner(android.content.pm.ApplicationInfo a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getApplicationBanner(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getActivityLogo(android.content.ComponentName a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getActivityLogo(android.content.Intent a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getApplicationLogo(android.content.pm.ApplicationInfo a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getApplicationLogo(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getUserBadgedIcon(android.graphics.drawable.Drawable a0, android.os.UserHandle a1) { throw new UnsupportedOperationException(); }
    @Override public android.graphics.drawable.Drawable getUserBadgedDrawableForDensity(android.graphics.drawable.Drawable a0, android.os.UserHandle a1, android.graphics.Rect a2, int a3) { throw new UnsupportedOperationException(); }
    @Override public java.lang.CharSequence getUserBadgedLabel(java.lang.CharSequence a0, android.os.UserHandle a1) { throw new UnsupportedOperationException(); }
    @Override public java.lang.CharSequence getText(java.lang.String a0, int a1, android.content.pm.ApplicationInfo a2) { throw new UnsupportedOperationException(); }
    @Override public android.content.res.XmlResourceParser getXml(java.lang.String a0, int a1, android.content.pm.ApplicationInfo a2) { throw new UnsupportedOperationException(); }
    @Override public java.lang.CharSequence getApplicationLabel(android.content.pm.ApplicationInfo a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.res.Resources getResourcesForActivity(android.content.ComponentName a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.res.Resources getResourcesForApplication(android.content.pm.ApplicationInfo a0) { throw new UnsupportedOperationException(); }
    @Override public android.content.res.Resources getResourcesForApplication(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public void verifyPendingInstall(int a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public void extendVerificationTimeout(int a0, int a1, long a2) { throw new UnsupportedOperationException(); }
    @Override public void setInstallerPackageName(java.lang.String a0, java.lang.String a1) { throw new UnsupportedOperationException(); }
    @Override public java.lang.String getInstallerPackageName(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public void addPackageToPreferred(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public void removePackageFromPreferred(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public java.util.List<android.content.pm.PackageInfo> getPreferredPackages(int a0) { throw new UnsupportedOperationException(); }
    @Override public void addPreferredActivity(android.content.IntentFilter a0, int a1, android.content.ComponentName[] a2, android.content.ComponentName a3) { throw new UnsupportedOperationException(); }
    @Override public void clearPackagePreferredActivities(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public int getPreferredActivities(java.util.List<android.content.IntentFilter> a0, java.util.List<android.content.ComponentName> a1, java.lang.String a2) { throw new UnsupportedOperationException(); }
    @Override public void setComponentEnabledSetting(android.content.ComponentName a0, int a1, int a2) { throw new UnsupportedOperationException(); }
    @Override public int getComponentEnabledSetting(android.content.ComponentName a0) { return onGetComponentEnabledSetting(); }
    @Override public void setApplicationEnabledSetting(java.lang.String a0, int a1, int a2) { throw new UnsupportedOperationException(); }
    @Override public int getApplicationEnabledSetting(java.lang.String a0) { throw new UnsupportedOperationException(); }
    @Override public boolean isSafeMode() { throw new UnsupportedOperationException(); }
    @Override public void setApplicationCategoryHint(java.lang.String a0, int a1) { throw new UnsupportedOperationException(); }
    @Override public android.content.pm.PackageInstaller getPackageInstaller() { throw new UnsupportedOperationException(); }
    @Override public boolean canRequestPackageInstalls() { throw new UnsupportedOperationException(); }
}
