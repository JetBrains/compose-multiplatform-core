/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#import <Foundation/Foundation.h>
#import <UIKit/UIKit.h>

NS_ASSUME_NONNULL_BEGIN

/// Maps `UIHingeStatus` to a Kotlin-visible enum with a stable raw value.
typedef NS_ENUM(NSInteger, CMPHingeStatus) {
    CMPHingeStatusUnknown = 0,
    CMPHingeStatusClosed = 1,
    CMPHingeStatusPartiallyOpen = 2,
    CMPHingeStatusFullyOpen = 3,
};

/// Maps `UIViewReservedRegionKind` to a Kotlin-visible enum.
typedef NS_ENUM(NSInteger, CMPWindowReservedRegionKind) {
    CMPWindowReservedRegionKindDivision = 0,
    CMPWindowReservedRegionKindOcclusion = 1,
};

/// Maps `UIViewReservedRegionQueryOptions` to Kotlin-visible options.
typedef NS_OPTIONS(NSUInteger, CMPWindowReservedRegionQueryOptions) {
    CMPWindowReservedRegionQueryOptionsNone = 0,
    CMPWindowReservedRegionQueryOptionsIncludeInactive = 1 << 0,
};

/// An immutable Kotlin-visible copy of a UIKit reserved region.
@interface CMPViewReservedRegion : NSObject

- (instancetype)init NS_UNAVAILABLE;
- (instancetype)new NS_UNAVAILABLE;

- (instancetype)initWithFrame:(CGRect)frame
                       margins:(UIEdgeInsets)margins
                        active:(BOOL)active NS_DESIGNATED_INITIALIZER;

@property (nonatomic, readonly) CGRect frame;
@property (nonatomic, readonly) UIEdgeInsets margins;
@property (nonatomic, readonly, getter=isActive) BOOL active;

@end

/// Receives hinge state already translated to Compose-owned types.
typedef void (^CMPHingeInteractionUpdateHandler)(
    BOOL isHingeAvailable,
    CMPHingeStatus status,
    CGFloat angle
);

/// Stateless access to the UIKit hinge and reserved-region APIs used by Compose UI.
@interface CMPWindowPostureUtils : NSObject

- (instancetype)init NS_UNAVAILABLE;
- (instancetype)new NS_UNAVAILABLE;

/// Returns whether the current OS provides the UIKit hinge interaction API.
+ (BOOL)isHingeSupported;

/// Creates a UIKit interaction object, or returns `nil` on unsupported OS versions.
+ (nullable id<UIInteraction>)hingeInteractionWithUpdateHandler:
    (CMPHingeInteractionUpdateHandler)updateHandler;

/// Returns reserved regions in the view's coordinate space.
///
/// On unsupported OS versions this returns an empty array.
+ (NSArray<CMPViewReservedRegion *> *)reservedRegionsInView:(UIView *)view
                                                       kind:(CMPWindowReservedRegionKind)kind
                                                    options:(CMPWindowReservedRegionQueryOptions)options;

@end

NS_ASSUME_NONNULL_END
