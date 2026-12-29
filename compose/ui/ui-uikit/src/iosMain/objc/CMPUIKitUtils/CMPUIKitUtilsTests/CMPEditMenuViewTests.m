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

#import <XCTest/XCTest.h>
#import "CMPEditMenuView.h"

@interface CMPEditMenuView (Testing)
@property (readwrite) UIEditMenuInteraction *editInteraction API_AVAILABLE(ios(16.0));
@end

@interface CMPTestEditMenuView : CMPEditMenuView
@end

@implementation CMPTestEditMenuView

- (BOOL)isSecureTextEntry {
    return NO;
}

- (BOOL)isEditable {
    return NO;
}

@end

@interface CMPEditMenuViewTests : XCTestCase
@end

@implementation CMPEditMenuViewTests

- (void)testEditInteractionIsPerInstance {
    if (@available(iOS 16.0, *)) {
        CMPTestEditMenuView *firstView = [[CMPTestEditMenuView alloc] initWithFrame:CGRectZero];
        CMPTestEditMenuView *secondView = [[CMPTestEditMenuView alloc] initWithFrame:CGRectZero];

        UIEditMenuInteraction *firstInteraction = [[UIEditMenuInteraction alloc] initWithDelegate:nil];
        UIEditMenuInteraction *secondInteraction = [[UIEditMenuInteraction alloc] initWithDelegate:nil];

        firstView.editInteraction = firstInteraction;
        XCTAssertEqual(firstView.editInteraction, firstInteraction);
        XCTAssertNil(secondView.editInteraction);

        secondView.editInteraction = secondInteraction;
        XCTAssertEqual(firstView.editInteraction, firstInteraction);
        XCTAssertEqual(secondView.editInteraction, secondInteraction);

        secondView.editInteraction = nil;
        XCTAssertEqual(firstView.editInteraction, firstInteraction);
        XCTAssertNil(secondView.editInteraction);
    }
}

- (void)testEditInteractionIsReleasedWithView {
    if (@available(iOS 16.0, *)) {
        __weak UIEditMenuInteraction *weakInteraction = nil;
        @autoreleasepool {
            CMPTestEditMenuView *view = [[CMPTestEditMenuView alloc] initWithFrame:CGRectZero];
            UIEditMenuInteraction *interaction = [[UIEditMenuInteraction alloc] initWithDelegate:nil];
            view.editInteraction = interaction;
            weakInteraction = interaction;
            XCTAssertNotNil(weakInteraction);
        }
        XCTAssertNil(weakInteraction);
    }
}

@end
