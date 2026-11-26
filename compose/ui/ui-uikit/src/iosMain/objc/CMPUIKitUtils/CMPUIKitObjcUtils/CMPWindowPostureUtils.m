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

#import "CMPWindowPostureUtils.h"

// Referencing new UIKit classes directly can embed class symbols into the static library and
// prevent applications from linking against older iOS SDKs. The protocols below only declare the
// selectors used by this file; classes are resolved at runtime.
@protocol CMPUIHinge <NSObject>
@property (nonatomic, readonly) NSInteger status;
@property (nonatomic, readonly) CGFloat angle;
@end

@protocol CMPUIHingeInteractionUpdate <NSObject>
@property (nonatomic, readonly, nullable) id<CMPUIHinge> hinge;
@end

typedef void (^CMPUIKitHingeUpdateHandler)(id interaction, id update);

@protocol CMPUIHingeInteractionFactory <NSObject>
- (instancetype)initWithUpdateHandler:(CMPUIKitHingeUpdateHandler)updateHandler;
@end

@protocol CMPUIViewReservedRegionKindFactory <NSObject>
+ (instancetype)divisionRegionKind;
+ (instancetype)occlusionRegionKind;
@end

@protocol CMPUIViewReservedRegion <NSObject>
@property (nonatomic, readonly) CGRect frame;
@property (nonatomic, readonly) UIEdgeInsets margins;
@property (nonatomic, readonly, getter=isActive) BOOL active;
@end

@interface UIView (CMPWindowPostureUtils)
- (NSArray *)reservedRegionsOfKind:(id)kind options:(NSUInteger)options;
@end

static CMPHingeStatus CMPHingeStatusFromRawStatus(NSInteger status) {
    switch (status) {
        case 1:
            return CMPHingeStatusClosed;
        case 2:
            return CMPHingeStatusPartiallyOpen;
        case 3:
            return CMPHingeStatusFullyOpen;
        default:
            return CMPHingeStatusUnknown;
    }
}

@implementation CMPViewReservedRegion {
    CGRect _frame;
    UIEdgeInsets _margins;
    BOOL _active;
}

- (instancetype)initWithFrame:(CGRect)frame
                       margins:(UIEdgeInsets)margins
                        active:(BOOL)active {
    self = [super init];
    if (self == nil) {
        return nil;
    }

    _frame = frame;
    _margins = margins;
    _active = active;
    return self;
}

@end

@implementation CMPWindowPostureUtils

+ (BOOL)isHingeSupported {
    if (@available(iOS 27.1, *)) {
        return NSClassFromString(@"UIHingeInteraction") != nil;
    }
    return NO;
}

+ (nullable id<UIInteraction>)hingeInteractionWithUpdateHandler:
    (CMPHingeInteractionUpdateHandler)updateHandler {
    if (@available(iOS 27.1, *)) {
        Class interactionClass = NSClassFromString(@"UIHingeInteraction");
        if (interactionClass == nil) {
            return nil;
        }

        id<CMPUIHingeInteractionFactory> factory = [interactionClass alloc];
        return [factory initWithUpdateHandler:^(id interaction,
                                                id rawUpdate) {
            id<CMPUIHingeInteractionUpdate> update = (id<CMPUIHingeInteractionUpdate>)rawUpdate;
            id<CMPUIHinge> hinge = update.hinge;
            if (hinge == nil) {
                updateHandler(NO, CMPHingeStatusUnknown, 0.0);
            } else {
                updateHandler(
                    YES,
                    CMPHingeStatusFromRawStatus(hinge.status),
                    hinge.angle
                );
            }
        }];
    }
    return nil;
}

+ (NSArray<CMPViewReservedRegion *> *)reservedRegionsInView:(UIView *)view
                                                       kind:(CMPWindowReservedRegionKind)kind
                                                    options:(CMPWindowReservedRegionQueryOptions)options {
    if (@available(iOS 27.1, *)) {
        Class<CMPUIViewReservedRegionKindFactory> regionKindClass =
            (Class<CMPUIViewReservedRegionKindFactory>)NSClassFromString(@"UIViewReservedRegionKind");
        if (regionKindClass == nil) {
            return @[];
        }

        id regionKind;
        switch (kind) {
            case CMPWindowReservedRegionKindDivision:
                regionKind = [regionKindClass divisionRegionKind];
                break;
            case CMPWindowReservedRegionKindOcclusion:
                regionKind = [regionKindClass occlusionRegionKind];
                break;
            default:
                return @[];
        }

        NSArray *regions = [view reservedRegionsOfKind:regionKind options:options];
        NSMutableArray<CMPViewReservedRegion *> *wrappedRegions = [NSMutableArray array];
        for (id rawRegion in regions) {
            id<CMPUIViewReservedRegion> region = (id<CMPUIViewReservedRegion>)rawRegion;
            [wrappedRegions addObject:[[CMPViewReservedRegion alloc]
                initWithFrame:region.frame
                         margins:region.margins
                          active:region.active]];
        }
        return wrappedRegions;
    }
    return @[];
}

@end
